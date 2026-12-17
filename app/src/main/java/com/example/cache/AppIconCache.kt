package com.example.cache

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Process
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.ImageView
import androidx.core.graphics.ColorUtils
import com.example.crash.CrashReporter
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Modelo precargado estilo Lawnchair/Launcher3 pensado para 300+ apps a 60 fps:
 * 1) Caché en disco al tamaño exacto en pantalla (`iconSizePx`) con iconos ya aplanados
 *    (incluidos AdaptiveIconDrawable) + mapa persistente de color dominante por paquete.
 * 2) Al arrancar el launcher, un hilo de baja prioridad (`THREAD_PRIORITY_BACKGROUND`)
 *    precarga TODOS los iconos a memoria usando `Bitmap.Config.HARDWARE` (subida directa
 *    a textura sin tirones en el primer dibujado): primero ~30 del cajón y luego lotes de 20,
 *    notificando a los adaptadores por lote.
 * 3) Mientras un icono aún no está en RAM, se muestra un placeholder redondeado con su
 *    color dominante (nunca un hueco vacío). Sin pausa durante scroll rápido ni cancelación
 *    al reciclar filas.
 */
class AppIconCache(
    private val context: Context,
    private val frozenIconBytesLookup: suspend (String) -> ByteArray? = { null }
) {

    companion object {
        const val INITIAL_PRELOAD_BATCH = 30
        const val SUBSEQUENT_PRELOAD_BATCH = 20
        private const val COLORS_FILE_NAME = "dominant_colors_v1.dat"
        private const val DEFAULT_FALLBACK_COLOR = 0xFF4F7CAC.toInt()

        /**
         * Devuelve un par (bitmap_software, debe_reciclarse) seguro para usar en `Canvas` por software.
         * Si [bmp] es `HARDWARE`, crea una copia temporal `ARGB_8888` (`debe_reciclarse = true`).
         */
        fun copyHardwareToSoftwareIfNeeded(bmp: Bitmap?): Pair<Bitmap, Boolean>? {
            if (bmp == null || bmp.isRecycled) return null
            if (bmp.config != Bitmap.Config.HARDWARE) {
                return bmp to false
            }
            return try {
                val swCopy = bmp.copy(Bitmap.Config.ARGB_8888, false) ?: return null
                swCopy to true
            } catch (_: Throwable) {
                null
            }
        }
    }

    private val pm: PackageManager = context.packageManager

    private val lowPriorityDispatcher = Executors.newSingleThreadExecutor { runnable ->
        Thread {
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            } catch (_: Throwable) {
            }
            runnable.run()
        }.apply {
            name = "FrostIconPreloader"
            priority = Thread.MIN_PRIORITY
            isDaemon = true
        }
    }.asCoroutineDispatcher()

    private val preloadScope = CoroutineScope(
        SupervisorJob() + lowPriorityDispatcher + CrashReporter.coroutineExceptionHandler
    )
    private val ioScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CrashReporter.coroutineExceptionHandler
    )

    val iconSizePx: Int = (52f * context.resources.displayMetrics.density)
        .toInt()
        .coerceIn(72, 168)

    @Volatile
    private var placeholderCornerRadiusPx: Float = 14f * context.resources.displayMetrics.density

    private val diskCacheDir: File by lazy {
        File(context.cacheDir, "frost_icons_v4_$iconSizePx").apply {
            if (!exists()) mkdirs()
        }
    }

    private val colorsIndexFile: File by lazy {
        File(diskCacheDir, COLORS_FILE_NAME)
    }

    private val colorsWriteLock = Any()
    private val preloadGeneration = AtomicInteger(0)

    private val preloadedIcons = ConcurrentHashMap<String, Bitmap>()
    private val dominantColors = ConcurrentHashMap<String, Int>()
    private val placeholderCache = ConcurrentHashMap<Int, Drawable.ConstantState>()

    private val _batchReadyPackages = MutableSharedFlow<Set<String>>(extraBufferCapacity = 64)
    val batchReadyPackages: SharedFlow<Set<String>> = _batchReadyPackages.asSharedFlow()

    init {
        loadDominantColorsFromDisk()
        ioScope.launch {
            try {
                val legacyDir = File(context.cacheDir, "frost_icons_v3_$iconSizePx")
                if (legacyDir.exists()) legacyDir.deleteRecursively()
            } catch (_: Throwable) {
            }
        }
    }

    fun getPreloaded(packageName: String): Bitmap? =
        preloadedIcons[packageName]?.takeIf { !it.isRecycled }

    fun putPreloadedForTest(packageName: String, bitmap: Bitmap) {
        if (!bitmap.isRecycled) {
            preloadedIcons[packageName] = bitmap
            if (!dominantColors.containsKey(packageName) && bitmap.config != Bitmap.Config.HARDWARE) {
                dominantColors[packageName] = computeDominantColor(bitmap)
            }
        }
    }

    fun getDominantColor(packageName: String): Int {
        dominantColors[packageName]?.let { return it }
        // Color determinista suave derivado del paquete si nunca se ha cacheado aún
        val h = (packageName.hashCode() and 0x7FFFFFFF)
        val hue = (h % 360).toFloat()
        return Color.HSVToColor(255, floatArrayOf(hue, 0.34f, 0.72f))
    }

    fun getStoredDominantColorOrNull(packageName: String): Int? = dominantColors[packageName]

    fun updatePlaceholderCornerRadiusDp(cornerRadiusDp: Float) {
        val newPx = cornerRadiusDp.coerceIn(0f, 28f) * context.resources.displayMetrics.density
        if (kotlin.math.abs(newPx - placeholderCornerRadiusPx) > 0.5f) {
            placeholderCornerRadiusPx = newPx
            placeholderCache.clear()
        }
    }

    fun applyIconCornerOutline(imageView: ImageView, cornerRadiusDp: Float) {
        val radiusPx = cornerRadiusDp.coerceIn(0f, 28f) * imageView.resources.displayMetrics.density
        val prevTag = imageView.tag as? Float
        if (prevTag != null && kotlin.math.abs(prevTag - radiusPx) < 0.5f) return
        imageView.tag = radiusPx
        if (radiusPx <= 0.5f) {
            imageView.clipToOutline = false
            imageView.outlineProvider = ViewOutlineProvider.BACKGROUND
        } else {
            imageView.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, radiusPx)
                }
            }
            imageView.clipToOutline = true
        }
    }

    /**
     * Enlace síncrono sin corrutinas ni cancelación:
     * - Si el icono ya está precargado en RAM (`Bitmap.Config.HARDWARE`), se pinta directo.
     * - Si aún no está listo, dibuja el placeholder redondeado con su color dominante.
     */
    fun bindIcon(imageView: ImageView, packageName: String) {
        val preloaded = getPreloaded(packageName)
        if (preloaded != null) {
            imageView.setImageBitmap(preloaded)
        } else {
            imageView.setImageDrawable(createPlaceholderDrawable(getDominantColor(packageName)))
        }
    }

    /**
     * Precarga TODOS los iconos del cajón al arrancar en un hilo de segundo plano de baja prioridad:
     * - Primero los ~30 iniciales en orden del cajón.
     * - Luego en lotes de 20.
     * - Emite cada lote listo para que los adaptadores notifiquen solo los elementos afectados.
     */
    fun preloadAllAtStartup(orderedPackages: List<Pair<String, String?>>) {
        if (orderedPackages.isEmpty()) return
        val gen = preloadGeneration.incrementAndGet()

        preloadScope.launch {
            preloadAllInternal(orderedPackages, gen)
        }
    }

    internal suspend fun preloadAllInternal(
        orderedPackages: List<Pair<String, String?>>,
        generation: Int = preloadGeneration.get()
    ) {
        if (orderedPackages.isEmpty()) return

        val firstBatch = orderedPackages.take(INITIAL_PRELOAD_BATCH)
        loadAndEmitBatch(firstBatch, generation)

        val remaining = orderedPackages.drop(INITIAL_PRELOAD_BATCH)
        if (remaining.isNotEmpty()) {
            for (chunk in remaining.chunked(SUBSEQUENT_PRELOAD_BATCH)) {
                if (generation != preloadGeneration.get()) return
                loadAndEmitBatch(chunk, generation)
            }
        }
    }

    private suspend fun loadAndEmitBatch(
        batch: List<Pair<String, String?>>,
        generation: Int
    ) {
        val readyInBatch = HashSet<String>(batch.size)
        var colorsChanged = false

        for ((pkg, comp) in batch) {
            if (generation != preloadGeneration.get()) return
            if (getPreloaded(pkg) != null) {
                continue
            }
            val result = loadHardwareBitmapAndColor(pkg, comp)
            if (result != null) {
                val (hwBitmap, domColor, colorNewlyComputed) = result
                preloadedIcons[pkg] = hwBitmap
                if (domColor != null) {
                    val prev = dominantColors.put(pkg, domColor)
                    if (colorNewlyComputed && prev != domColor) {
                        colorsChanged = true
                    }
                }
                readyInBatch.add(pkg)
            }
        }

        if (colorsChanged) {
            saveDominantColorsToDisk()
        }
        if (readyInBatch.isNotEmpty()) {
            _batchReadyPackages.emit(readyInBatch)
        }
    }

    /**
     * Actualiza únicamente el icono de un paquete tras instalación o actualización en LauncherApps.Callback.
     */
    fun updateSinglePackage(packageName: String, componentNameFlat: String?) {
        ioScope.launch {
            updateSinglePackageSuspend(packageName, componentNameFlat)
        }
    }

    suspend fun updateSinglePackageSuspend(packageName: String, componentNameFlat: String?) {
        withContext(Dispatchers.IO) {
            val sw = loadAndFlattenIconFromPm(packageName, componentNameFlat) ?: return@withContext
            val domColor = computeDominantColor(sw)
            dominantColors[packageName] = domColor
            writeToDiskCache(packageName, sw)
            saveDominantColorsToDisk()

            val hw = decodeHardwareFromDiskOrConvert(packageName, sw)
            preloadedIcons[packageName] = hw
            _batchReadyPackages.emit(setOf(packageName))
        }
    }

    /**
     * Elimina únicamente el paquete desinstalado de RAM, disco y mapa de colores dominantes.
     */
    fun removePackage(packageName: String) {
        preloadedIcons.remove(packageName)
        if (dominantColors.remove(packageName) != null) {
            ioScope.launch { saveDominantColorsToDisk() }
        }
        try {
            val f = getDiskCacheFile(packageName)
            if (f.exists()) f.delete()
        } catch (_: Throwable) {
        }
    }

    /**
     * Exporta el icono reducido en PNG (ByteArray) en formato software ARGB_8888 ANTES de ejecutar pm disable-user.
     * Nunca comprime directamente un Bitmap.Config.HARDWARE.
     */
    suspend fun exportIconPngBytes(packageName: String, componentNameFlat: String?): ByteArray? =
        withContext(Dispatchers.IO) {
            val swBitmap: Bitmap = readSoftwareFromDiskCache(packageName)
                ?: getPreloaded(packageName)?.takeIf { it.config != Bitmap.Config.HARDWARE }?.also { sw ->
                    if (!getDiskCacheFile(packageName).exists()) {
                        dominantColors[packageName] = computeDominantColor(sw)
                        writeToDiskCache(packageName, sw)
                        saveDominantColorsToDisk()
                    }
                }
                ?: loadAndFlattenIconFromPm(packageName, componentNameFlat)?.also { sw ->
                    val color = computeDominantColor(sw)
                    dominantColors[packageName] = color
                    writeToDiskCache(packageName, sw)
                    saveDominantColorsToDisk()
                    preloadedIcons.putIfAbsent(packageName, decodeHardwareFromDiskOrConvert(packageName, sw))
                }
                ?: return@withContext null

            try {
                ByteArrayOutputStream().use { out ->
                    swBitmap.compress(Bitmap.CompressFormat.PNG, 90, out)
                    out.toByteArray()
                }
            } catch (_: Throwable) {
                null
            }
        }

    fun decodePngBytes(bytes: ByteArray?): Bitmap? {
        if (bytes == null || bytes.isEmpty()) return null
        return try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (_: Throwable) {
            null
        }
    }

    fun getDiskCacheFile(packageName: String): File =
        File(diskCacheDir, "${hashKey(packageName)}.webp")

    fun getPreloadedCount(): Int = preloadedIcons.size

    fun clearAllInMemoryForTest() {
        preloadGeneration.incrementAndGet()
        preloadedIcons.clear()
    }

    private data class LoadedIcon(
        val bitmap: Bitmap,
        val dominantColor: Int?,
        val colorNewlyComputed: Boolean
    )

    private suspend fun loadHardwareBitmapAndColor(
        packageName: String,
        componentNameFlat: String?
    ): LoadedIcon? {
        val diskFile = getDiskCacheFile(packageName)
        if (diskFile.exists() && diskFile.length() > 0L) {
            var domColor = dominantColors[packageName]
            var newlyComputed = false
            if (domColor == null) {
                val sw = readSoftwareFromDiskCache(packageName)
                if (sw != null) {
                    domColor = computeDominantColor(sw)
                    newlyComputed = true
                    val hw = decodeHardwareFromDiskOrConvert(packageName, sw)
                    return LoadedIcon(hw, domColor, newlyComputed)
                }
            }
            val hw = decodeHardwareFromDiskFile(diskFile)
            if (hw != null) {
                return LoadedIcon(hw, domColor, newlyComputed)
            }
        }

        // 2. Respaldo desde tabla local frozen_apps (app congelada oculta por Android)
        val frozenBytes = frozenIconBytesLookup(packageName)
        if (frozenBytes != null) {
            val decoded = decodePngBytes(frozenBytes)
            if (decoded != null) {
                val exactSw = ensureExactSoftwareSize(decoded)
                val domColor = computeDominantColor(exactSw)
                writeToDiskCache(packageName, exactSw)
                val hw = decodeHardwareFromDiskOrConvert(packageName, exactSw)
                return LoadedIcon(hw, domColor, colorNewlyComputed = true)
            }
        }

        // 3. PackageManager -> aplanar a tamaño exacto, calcular color dominante y persistir
        val fromPm = loadAndFlattenIconFromPm(packageName, componentNameFlat) ?: return null
        val domColor = computeDominantColor(fromPm)
        writeToDiskCache(packageName, fromPm)
        val hw = decodeHardwareFromDiskOrConvert(packageName, fromPm)
        return LoadedIcon(hw, domColor, colorNewlyComputed = true)
    }

    private fun decodeHardwareFromDiskFile(file: File): Bitmap? {
        return try {
            val opts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.HARDWARE
                inMutable = false
            }
            BitmapFactory.decodeFile(file.absolutePath, opts)
                ?: BitmapFactory.decodeFile(file.absolutePath)
        } catch (_: Throwable) {
            try {
                BitmapFactory.decodeFile(file.absolutePath)
            } catch (_: Throwable) {
                null
            }
        }
    }

    private fun decodeHardwareFromDiskOrConvert(packageName: String, swBitmap: Bitmap): Bitmap {
        val file = getDiskCacheFile(packageName)
        if (file.exists() && file.length() > 0L) {
            decodeHardwareFromDiskFile(file)?.let { return it }
        }
        return toHardwareBitmap(swBitmap)
    }

    internal fun toHardwareBitmap(src: Bitmap): Bitmap {
        if (src.config == Bitmap.Config.HARDWARE) return src
        return try {
            src.copy(Bitmap.Config.HARDWARE, false) ?: src
        } catch (_: Throwable) {
            src
        }
    }

    /**
     * Obtiene una copia ARGB_8888 apta para `Canvas` por software (p. ej. fantasma de arrastre).
     * El booleano indica si el invocador debe llamar a `recycle()` al terminar de dibujar.
     */
    fun obtainSoftwareBitmapForCanvas(packageName: String): Pair<Bitmap, Boolean>? {
        copyHardwareToSoftwareIfNeeded(getPreloaded(packageName))?.let { return it }
        val fromDisk = readSoftwareFromDiskCache(packageName)
        if (fromDisk != null && !fromDisk.isRecycled && fromDisk.config != Bitmap.Config.HARDWARE) {
            return fromDisk to true
        }
        return null
    }

    private fun readSoftwareFromDiskCache(packageName: String): Bitmap? {
        val file = getDiskCacheFile(packageName)
        if (!file.exists() || file.length() == 0L) return null
        return try {
            val opts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inMutable = false
            }
            BitmapFactory.decodeFile(file.absolutePath, opts)
        } catch (_: Throwable) {
            null
        }
    }

    private fun writeToDiskCache(packageName: String, swBitmap: Bitmap) {
        if (swBitmap.isRecycled || swBitmap.config == Bitmap.Config.HARDWARE) return
        val target = getDiskCacheFile(packageName)
        val tmp = File(diskCacheDir, "${target.name}.tmp")
        try {
            val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                @Suppress("DEPRECATION")
                Bitmap.CompressFormat.WEBP
            }
            var written = FileOutputStream(tmp).use { fos ->
                swBitmap.compress(format, 88, fos)
            }
            if (!written || tmp.length() == 0L) {
                written = FileOutputStream(tmp).use { fos ->
                    swBitmap.compress(Bitmap.CompressFormat.PNG, 90, fos)
                }
            }
            if (written && tmp.exists() && tmp.length() > 0L) {
                tmp.renameTo(target)
            } else if (tmp.exists()) {
                tmp.delete()
            }
        } catch (_: Throwable) {
            try {
                if (tmp.exists()) tmp.delete()
            } catch (_: Throwable) {
            }
        }
    }

    private fun loadAndFlattenIconFromPm(packageName: String, componentNameFlat: String?): Bitmap? {
        return try {
            val drawable: Drawable = if (!componentNameFlat.isNullOrBlank()) {
                val comp = ComponentName.unflattenFromString(componentNameFlat)
                if (comp != null) {
                    try {
                        pm.getActivityIcon(comp)
                    } catch (_: Exception) {
                        pm.getApplicationIcon(packageName)
                    }
                } else {
                    pm.getApplicationIcon(packageName)
                }
            } else {
                pm.getApplicationIcon(packageName)
            }
            flattenDrawableToExactBitmap(drawable, iconSizePx)
        } catch (_: Exception) {
            null
        }
    }

    private fun ensureExactSoftwareSize(bitmap: Bitmap): Bitmap {
        val sized = if (bitmap.width == iconSizePx && bitmap.height == iconSizePx) {
            bitmap
        } else {
            Bitmap.createScaledBitmap(bitmap, iconSizePx, iconSizePx, true)
        }
        return if (sized.config == Bitmap.Config.ARGB_8888) {
            sized
        } else {
            sized.copy(Bitmap.Config.ARGB_8888, false) ?: sized
        }
    }

    /**
     * Aplana cualquier Drawable (incluyendo AdaptiveIconDrawable en máscara redondeada estilo
     * Lawnchair/Launcher3) en un único Bitmap ARGB_8888 al tamaño exacto de pantalla.
     */
    internal fun flattenDrawableToExactBitmap(drawable: Drawable, targetPx: Int): Bitmap {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && drawable is AdaptiveIconDrawable) {
            val bitmap = Bitmap.createBitmap(targetPx, targetPx, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            // Los AdaptiveIconDrawable usan el ~22% extra de bleed alrededor del 108dp viewport;
            // renderizamos completo para que ViewOutlineProvider aplique cualquier iconCornerRadiusDp del tema.
            val inset = (targetPx * 0.22f).toInt()
            drawable.setBounds(-inset, -inset, targetPx + inset, targetPx + inset)
            drawable.draw(canvas)
            return bitmap
        }

        if (drawable is BitmapDrawable && drawable.bitmap != null) {
            val src = drawable.bitmap
            if (src.width > 0 && src.height > 0 && !src.isRecycled) {
                return normalizeLegacyBitmap(src, targetPx)
            }
        }

        val rawBitmap = Bitmap.createBitmap(targetPx, targetPx, Bitmap.Config.ARGB_8888)
        val rawCanvas = Canvas(rawBitmap)
        drawable.setBounds(0, 0, targetPx, targetPx)
        drawable.draw(rawCanvas)
        val normalized = normalizeLegacyBitmap(rawBitmap, targetPx)
        if (normalized !== rawBitmap && !rawBitmap.isRecycled) {
            rawBitmap.recycle()
        }
        return normalized
    }

    /**
     * Normaliza iconos heredados (cajas cuadradas opacas o siluetas flotantes irregulares)
     * dentro de una loseta uniforme para que compartan proporción y aire visual con iconos adaptativos.
     */
    internal fun normalizeLegacyBitmap(src: Bitmap, targetPx: Int): Bitmap {
        val safeSrc = if (src.config == Bitmap.Config.HARDWARE) {
            src.copy(Bitmap.Config.ARGB_8888, false) ?: return src
        } else {
            src
        }
        val sw = safeSrc.width.coerceAtLeast(1)
        val sh = safeSrc.height.coerceAtLeast(1)

        val insetX = (sw * 0.04f).toInt().coerceIn(0, (sw - 1).coerceAtLeast(0))
        val insetY = (sh * 0.04f).toInt().coerceIn(0, (sh - 1).coerceAtLeast(0))
        val corners = intArrayOf(
            safeSrc.getPixel(insetX, insetY),
            safeSrc.getPixel((sw - 1 - insetX).coerceAtLeast(0), insetY),
            safeSrc.getPixel(insetX, (sh - 1 - insetY).coerceAtLeast(0)),
            safeSrc.getPixel((sw - 1 - insetX).coerceAtLeast(0), (sh - 1 - insetY).coerceAtLeast(0))
        )
        val midEdges = intArrayOf(
            safeSrc.getPixel(sw / 2, insetY),
            safeSrc.getPixel(insetX, sh / 2),
            safeSrc.getPixel((sw - 1 - insetX).coerceAtLeast(0), sh / 2),
            safeSrc.getPixel(sw / 2, (sh - 1 - insetY).coerceAtLeast(0))
        )

        val opaqueCorners = corners.count { Color.alpha(it) >= 225 }
        val opaqueMidEdges = midEdges.count { Color.alpha(it) >= 225 }

        // Ya viene redondeado a sangre (esquinas transparentes + bordes centrales opacos)
        val alreadyRoundedFullBleed = opaqueCorners == 0 && opaqueMidEdges >= 3
        val out = Bitmap.createBitmap(targetPx, targetPx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val srcRect = Rect(0, 0, sw, sh)

        if (alreadyRoundedFullBleed) {
            val dstRect = Rect(0, 0, targetPx, targetPx)
            canvas.drawBitmap(safeSrc, srcRect, dstRect, paint)
        } else if (opaqueCorners >= 3) {
            // Caja cuadrada opaca heredada: conservamos su tono base suavizado y reducimos el contenido al 84%
            val avgR = corners.map { Color.red(it) }.average().roundToInt().coerceIn(0, 255)
            val avgG = corners.map { Color.green(it) }.average().roundToInt().coerceIn(0, 255)
            val avgB = corners.map { Color.blue(it) }.average().roundToInt().coerceIn(0, 255)
            val cornerBase = Color.rgb(avgR, avgG, avgB)
            canvas.drawColor(ColorUtils.blendARGB(cornerBase, 0xFFF2F6FA.toInt(), 0.14f))
            val margin = (targetPx * 0.08f).roundToInt().coerceAtLeast(1)
            val dstRect = Rect(margin, margin, (targetPx - margin).coerceAtLeast(margin + 1), (targetPx - margin).coerceAtLeast(margin + 1))
            canvas.drawBitmap(safeSrc, srcRect, dstRect, paint)
        } else {
            // Silueta suelta o con márgenes transparentes irregulares: loseta uniforme limpia al 78%
            val dom = computeDominantColor(safeSrc)
            val backing = ColorUtils.blendARGB(0xFFF3F7FB.toInt(), dom, 0.16f)
            canvas.drawColor(backing)
            val margin = (targetPx * 0.11f).roundToInt().coerceAtLeast(1)
            val dstRect = Rect(margin, margin, (targetPx - margin).coerceAtLeast(margin + 1), (targetPx - margin).coerceAtLeast(margin + 1))
            canvas.drawBitmap(safeSrc, srcRect, dstRect, paint)
        }

        if (safeSrc !== src && !safeSrc.isRecycled) {
            safeSrc.recycle()
        }
        return out
    }

    /**
     * Calcula el color dominante del icono (priorizando tonos saturados no transparentes ni blanco/negro puros).
     */
    internal fun computeDominantColor(bitmap: Bitmap): Int {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0 ||
            bitmap.config == Bitmap.Config.HARDWARE
        ) {
            return DEFAULT_FALLBACK_COLOR
        }

        val w = bitmap.width
        val h = bitmap.height
        val step = (minOf(w, h) / 18).coerceAtLeast(1)
        val bucketScores = HashMap<Int, Float>(64)
        val bucketSumR = HashMap<Int, Long>(64)
        val bucketSumG = HashMap<Int, Long>(64)
        val bucketSumB = HashMap<Int, Long>(64)
        val bucketCounts = HashMap<Int, Int>(64)
        val hsv = FloatArray(3)

        var fallbackR = 0L
        var fallbackG = 0L
        var fallbackB = 0L
        var fallbackCount = 0

        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                val pixel = bitmap.getPixel(x, y)
                val alpha = Color.alpha(pixel)
                if (alpha >= 128) {
                    val r = Color.red(pixel)
                    val g = Color.green(pixel)
                    val b = Color.blue(pixel)
                    fallbackR += r
                    fallbackG += g
                    fallbackB += b
                    fallbackCount++

                    Color.RGBToHSV(r, g, b, hsv)
                    val sat = hsv[1]
                    val valBright = hsv[2]
                    // Cuantización de 12 bits (4 bits por canal) para agrupar colores similares
                    val bucket = ((r shr 4) shl 8) or ((g shr 4) shl 4) or (b shr 4)
                    val weight = when {
                        valBright < 0.14f || (sat < 0.08f && valBright > 0.90f) -> 0.2f
                        else -> 1.0f + sat * 2.5f
                    }
                    bucketScores[bucket] = (bucketScores[bucket] ?: 0f) + weight
                    bucketSumR[bucket] = (bucketSumR[bucket] ?: 0L) + r
                    bucketSumG[bucket] = (bucketSumG[bucket] ?: 0L) + g
                    bucketSumB[bucket] = (bucketSumB[bucket] ?: 0L) + b
                    bucketCounts[bucket] = (bucketCounts[bucket] ?: 0) + 1
                }
                x += step
            }
            y += step
        }

        val bestBucket = bucketScores.maxByOrNull { it.value }?.key
        if (bestBucket != null) {
            val count = bucketCounts[bestBucket] ?: 0
            if (count > 0) {
                val r = ((bucketSumR[bestBucket] ?: 0L) / count).toInt().coerceIn(0, 255)
                val g = ((bucketSumG[bestBucket] ?: 0L) / count).toInt().coerceIn(0, 255)
                val b = ((bucketSumB[bestBucket] ?: 0L) / count).toInt().coerceIn(0, 255)
                return Color.argb(255, r, g, b)
            }
        }

        if (fallbackCount > 0) {
            return Color.argb(
                255,
                (fallbackR / fallbackCount).toInt().coerceIn(0, 255),
                (fallbackG / fallbackCount).toInt().coerceIn(0, 255),
                (fallbackB / fallbackCount).toInt().coerceIn(0, 255)
            )
        }
        return DEFAULT_FALLBACK_COLOR
    }

    private fun createPlaceholderDrawable(color: Int): Drawable {
        val state = placeholderCache[color]
        if (state != null) {
            return state.newDrawable()
        }
        val gd = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = placeholderCornerRadiusPx
            setColor(color)
        }
        gd.constantState?.let { placeholderCache[color] = it }
        return gd
    }

    private fun loadDominantColorsFromDisk() {
        val file = colorsIndexFile
        if (!file.exists() || file.length() == 0L) return
        synchronized(colorsWriteLock) {
            try {
                DataInputStream(FileInputStream(file).buffered()).use { dis ->
                    val count = dis.readInt().coerceIn(0, 10_000)
                    repeat(count) {
                        val pkg = dis.readUTF()
                        val color = dis.readInt()
                        dominantColors[pkg] = color
                    }
                }
            } catch (_: Throwable) {
            }
        }
    }

    private fun saveDominantColorsToDisk() {
        synchronized(colorsWriteLock) {
            val snapshot = dominantColors.entries.toList()
            val tmp = File(diskCacheDir, "$COLORS_FILE_NAME.tmp")
            try {
                DataOutputStream(FileOutputStream(tmp).buffered()).use { dos ->
                    dos.writeInt(snapshot.size)
                    for ((pkg, color) in snapshot) {
                        dos.writeUTF(pkg)
                        dos.writeInt(color)
                    }
                }
                if (tmp.exists()) {
                    tmp.renameTo(colorsIndexFile)
                }
            } catch (_: Throwable) {
                try {
                    if (tmp.exists()) tmp.delete()
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun hashKey(packageName: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(packageName.toByteArray())
        return digest.take(12).joinToString("") { "%02x".format(it) }
    }
}
