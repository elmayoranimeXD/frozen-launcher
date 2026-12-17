package com.example.theme

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import org.json.JSONObject
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * Analiza una sola vez la luminancia relativa WCAG de la imagen de fondo en 3 franjas horizontales
 * (superior, media e inferior) sobre un muestreo minúsculo (~48x84 px) y la persiste junto al tema.
 * Permite adaptar la sombra de las etiquetas y el scrim del escritorio sin modificar los colores del tema.
 */
object LuminanceAnalyzer {

    const val BAND_STATS_FILENAME = "bg_luminance.json"
    private const val SAMPLE_TARGET_W = 48
    private const val SAMPLE_TARGET_H = 84

    fun analyzeBitmap(bitmap: Bitmap): BackgroundBandLuminance {
        val srcW = bitmap.width
        val srcH = bitmap.height
        if (srcW <= 0 || srcH <= 0) {
            return BackgroundBandLuminance(isCustomBackground = true)
        }
        val targetW = srcW.coerceAtMost(SAMPLE_TARGET_W).coerceAtLeast(1)
        val targetH = srcH.coerceAtMost(SAMPLE_TARGET_H).coerceAtLeast(3)
        val tiny = if (srcW == targetW && srcH == targetH && !bitmap.isRecycled) {
            bitmap
        } else {
            Bitmap.createScaledBitmap(bitmap, targetW, targetH, false)
        }
        try {
            val h = tiny.height
            val w = tiny.width
            val third = (h / 3).coerceAtLeast(1)
            val twoThirds = (h * 2 / 3).coerceAtLeast(third + 1).coerceAtMost(h)

            var topSum = 0.0
            var topCount = 0
            var midSum = 0.0
            var midCount = 0
            var botSum = 0.0
            var botCount = 0

            val pixels = IntArray(w)
            for (y in 0 until h) {
                tiny.getPixels(pixels, 0, w, 0, y, w, 1)
                var rowSum = 0.0
                for (x in 0 until w) {
                    rowSum += relativeLuminance(pixels[x])
                }
                when {
                    y < third -> {
                        topSum += rowSum
                        topCount += w
                    }
                    y < twoThirds -> {
                        midSum += rowSum
                        midCount += w
                    }
                    else -> {
                        botSum += rowSum
                        botCount += w
                    }
                }
            }

            return BackgroundBandLuminance(
                top = (if (topCount > 0) (topSum / topCount).toFloat() else 0.5f).coerceIn(0f, 1f),
                middle = (if (midCount > 0) (midSum / midCount).toFloat() else 0.5f).coerceIn(0f, 1f),
                bottom = (if (botCount > 0) (botSum / botCount).toFloat() else 0.5f).coerceIn(0f, 1f),
                isCustomBackground = true
            )
        } finally {
            if (tiny !== bitmap && !tiny.isRecycled) {
                tiny.recycle()
            }
        }
    }

    fun analyzeFileDownsampled(bgFile: File): BackgroundBandLuminance? {
        if (!bgFile.exists() || !bgFile.isFile || bgFile.length() <= 0L) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(bgFile.absolutePath, bounds)
            val srcW = bounds.outWidth
            val srcH = bounds.outHeight
            if (srcW <= 0 || srcH <= 0) return null

            var sampleSize = 1
            while ((srcW / (sampleSize * 2)) >= SAMPLE_TARGET_W &&
                (srcH / (sampleSize * 2)) >= SAMPLE_TARGET_H
            ) {
                sampleSize *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = BitmapFactory.decodeFile(bgFile.absolutePath, opts) ?: return null
            try {
                analyzeBitmap(decoded)
            } finally {
                if (!decoded.isRecycled) decoded.recycle()
            }
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Calcula los alfas [arriba, centro, abajo] del velo vertical del escritorio:
     * - Respeta alfa base desde 0 (permite eliminar por completo el velo).
     * - Limita el refuerzo adaptativo a un máximo de +10 de alfa en las franjas superior
     *   (bajo el reloj) e inferior (bajo el dock), dejando casi limpia la franja central.
     */
    fun computeHomeScrimStopAlphas(
        baseScrimColor: Int,
        bands: BackgroundBandLuminance
    ): IntArray {
        val baseAlpha = Color.alpha(baseScrimColor).coerceIn(0, 140)
        val topBoost = if (bands.top > 0.55f) {
            (((bands.top - 0.55f) / 0.45f) * 10f).toInt().coerceIn(0, 10)
        } else {
            0
        }
        val botBoost = if (bands.bottom > 0.55f) {
            (((bands.bottom - 0.55f) / 0.45f) * 10f).toInt().coerceIn(0, 10)
        } else {
            0
        }
        val topAlpha = (baseAlpha + topBoost).coerceIn(0, 150)
        val midAlpha = if (baseAlpha == 0) 0 else (baseAlpha * 0.25f).toInt().coerceIn(0, 16)
        val botAlpha = (baseAlpha + botBoost).coerceIn(0, 150)
        return intArrayOf(topAlpha, midAlpha, botAlpha)
    }

    fun save(themeDir: File, bands: BackgroundBandLuminance) {
        try {
            if (!themeDir.exists()) themeDir.mkdirs()
            val json = JSONObject().apply {
                put("top", bands.top.toDouble())
                put("middle", bands.middle.toDouble())
                put("bottom", bands.bottom.toDouble())
                put("isCustomBackground", bands.isCustomBackground)
            }
            File(themeDir, BAND_STATS_FILENAME).writeText(json.toString(), StandardCharsets.UTF_8)
        } catch (_: Throwable) {
        }
    }

    fun loadOrNull(themeDir: File?): BackgroundBandLuminance? {
        if (themeDir == null) return null
        val file = File(themeDir, BAND_STATS_FILENAME)
        if (!file.exists() || !file.isFile) return null
        return try {
            val obj = JSONObject(file.readText(StandardCharsets.UTF_8))
            BackgroundBandLuminance(
                top = obj.optDouble("top", 0.5).toFloat().coerceIn(0f, 1f),
                middle = obj.optDouble("middle", 0.5).toFloat().coerceIn(0f, 1f),
                bottom = obj.optDouble("bottom", 0.5).toFloat().coerceIn(0f, 1f),
                isCustomBackground = obj.optBoolean("isCustomBackground", true)
            )
        } catch (_: Throwable) {
            null
        }
    }

    fun fromWallpaperColors(
        snapshot: WallpaperColorSnapshot?,
        isDarkMode: Boolean
    ): BackgroundBandLuminance {
        if (snapshot == null) {
            val fallback = if (isDarkMode) 0.22f else 0.72f
            return BackgroundBandLuminance(
                top = fallback,
                middle = fallback,
                bottom = fallback,
                isCustomBackground = false
            )
        }
        val primaryLum = relativeLuminance(snapshot.primaryColor).toFloat()
        val secondaryLum = (snapshot.secondaryColor?.let { relativeLuminance(it).toFloat() } ?: primaryLum)
        val tertiaryLum = (snapshot.tertiaryColor?.let { relativeLuminance(it).toFloat() } ?: secondaryLum)
        val hintBias = if (snapshot.supportsDarkText) 0.68f else 0.30f
        return BackgroundBandLuminance(
            top = ((primaryLum * 0.65f) + (hintBias * 0.35f)).coerceIn(0f, 1f),
            middle = ((secondaryLum * 0.65f) + (hintBias * 0.35f)).coerceIn(0f, 1f),
            bottom = ((tertiaryLum * 0.65f) + (hintBias * 0.35f)).coerceIn(0f, 1f),
            isCustomBackground = false
        )
    }

    fun relativeLuminance(argb: Int): Double {
        val r = Color.red(argb) / 255.0
        val g = Color.green(argb) / 255.0
        val b = Color.blue(argb) / 255.0
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }
}
