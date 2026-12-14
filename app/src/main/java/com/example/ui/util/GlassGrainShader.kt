package com.example.ui.util

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Color
import android.graphics.Shader
import java.util.Random

/**
 * Textura única compartida de grano monocromo sutil (96x96 px, TileMode.REPEAT) para superficies de cristal.
 * No reserva memoria por vista ni durante el método draw().
 */
object GlassGrainShader {

    private const val TILE_SIZE_PX = 96
    private const val PRNG_SEED = 0x46524F53L // "FROS"

    val bitmap: Bitmap by lazy {
        val bmp = Bitmap.createBitmap(TILE_SIZE_PX, TILE_SIZE_PX, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(TILE_SIZE_PX * TILE_SIZE_PX)
        val rng = Random(PRNG_SEED)
        for (i in pixels.indices) {
            // Ruido monocromo fino con contraste contenido para grano táctil sutil
            val luma = 110 + rng.nextInt(146) // 110..255
            val alpha = 150 + rng.nextInt(106) // 150..255 (modulado luego por glassGrainAlpha 0..0.08)
            pixels[i] = Color.argb(alpha, luma, luma, luma)
        }
        bmp.setPixels(pixels, 0, TILE_SIZE_PX, 0, 0, TILE_SIZE_PX, TILE_SIZE_PX)
        bmp
    }

    val shader: BitmapShader by lazy {
        BitmapShader(bitmap, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
    }
}
