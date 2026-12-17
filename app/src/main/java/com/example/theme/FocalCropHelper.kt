package com.example.theme

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.drawable.BitmapDrawable
import android.view.View
import android.widget.ImageView
import com.example.R

/**
 * Aplica fondos de tema de cualquier relación de aspecto usando `centerCrop` con foco
 * configurable (`focusX`, `focusY` en rango 0.0..1.0) o `fitCenter`, sin listeners duplicados.
 * Reutiliza una única `Matrix` cacheada y activa filtrado bilineal al dibujar el fondo.
 */
object FocalCropHelper {

    private data class FocalRequest(
        var bitmap: Bitmap,
        var scaleTypeKey: String,
        var focusX: Float,
        var focusY: Float,
        val cachedMatrix: Matrix = Matrix(),
        var lastViewW: Int = -1,
        var lastViewH: Int = -1,
        var lastBmpW: Int = -1,
        var lastBmpH: Int = -1,
        var lastAppliedFx: Float = Float.NaN,
        var lastAppliedFy: Float = Float.NaN,
        val layoutListener: View.OnLayoutChangeListener
    )

    fun applyBackground(
        imageView: ImageView,
        bitmap: Bitmap?,
        scaleTypeKey: String,
        focusX: Float = 0.5f,
        focusY: Float = 0.5f
    ) {
        if (bitmap == null || bitmap.isRecycled) {
            imageView.setImageDrawable(null)
            imageView.visibility = View.GONE
            return
        }

        val clampedFx = focusX.coerceIn(0f, 1f)
        val clampedFy = focusY.coerceIn(0f, 1f)

        if (scaleTypeKey == ThemeBackgroundSpec.SCALE_FIT_CENTER) {
            imageView.scaleType = ImageView.ScaleType.FIT_CENTER
            val existing = imageView.getTag(R.id.tag_focal_crop_listener) as? FocalRequest
            existing?.scaleTypeKey = scaleTypeKey
            imageView.setImageBitmap(bitmap)
            enableBilinearFiltering(imageView)
            imageView.visibility = View.VISIBLE
            return
        }

        imageView.scaleType = ImageView.ScaleType.MATRIX
        imageView.setImageBitmap(bitmap)
        enableBilinearFiltering(imageView)
        imageView.visibility = View.VISIBLE

        val existing = imageView.getTag(R.id.tag_focal_crop_listener) as? FocalRequest
        val request = if (existing != null) {
            existing.bitmap = bitmap
            existing.scaleTypeKey = scaleTypeKey
            existing.focusX = clampedFx
            existing.focusY = clampedFy
            existing
        } else {
            lateinit var holder: FocalRequest
            val listener = View.OnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                val iv = v as? ImageView ?: return@OnLayoutChangeListener
                if (holder.scaleTypeKey == ThemeBackgroundSpec.SCALE_FIT_CENTER) return@OnLayoutChangeListener
                applyCachedMatrixIfNeeded(iv, holder)
            }
            holder = FocalRequest(
                bitmap = bitmap,
                scaleTypeKey = scaleTypeKey,
                focusX = clampedFx,
                focusY = clampedFy,
                layoutListener = listener
            )
            imageView.addOnLayoutChangeListener(listener)
            imageView.setTag(R.id.tag_focal_crop_listener, holder)
            holder
        }

        applyCachedMatrixIfNeeded(imageView, request)
    }

    private fun enableBilinearFiltering(imageView: ImageView) {
        val bd = imageView.drawable as? BitmapDrawable ?: return
        bd.isFilterBitmap = true
        bd.paint.isFilterBitmap = true
        bd.paint.isDither = true
    }

    private fun applyCachedMatrixIfNeeded(imageView: ImageView, request: FocalRequest) {
        val bmp = request.bitmap
        val vw = imageView.width
        val vh = imageView.height
        if (bmp.isRecycled || vw <= 0 || vh <= 0) return

        val bw = bmp.width
        val bh = bmp.height
        val changed = vw != request.lastViewW ||
            vh != request.lastViewH ||
            bw != request.lastBmpW ||
            bh != request.lastBmpH ||
            request.focusX != request.lastAppliedFx ||
            request.focusY != request.lastAppliedFy

        if (changed) {
            computeFocalCropMatrix(
                viewWidth = vw.toFloat(),
                viewHeight = vh.toFloat(),
                bitmapWidth = bw.toFloat(),
                bitmapHeight = bh.toFloat(),
                focusX = request.focusX,
                focusY = request.focusY,
                outMatrix = request.cachedMatrix
            )
            request.lastViewW = vw
            request.lastViewH = vh
            request.lastBmpW = bw
            request.lastBmpH = bh
            request.lastAppliedFx = request.focusX
            request.lastAppliedFy = request.focusY
        }
        imageView.imageMatrix = request.cachedMatrix
    }

    fun computeFocalCropMatrix(
        viewWidth: Float,
        viewHeight: Float,
        bitmapWidth: Float,
        bitmapHeight: Float,
        focusX: Float,
        focusY: Float,
        outMatrix: Matrix
    ) {
        outMatrix.reset()
        if (viewWidth <= 0f || viewHeight <= 0f || bitmapWidth <= 0f || bitmapHeight <= 0f) {
            return
        }
        val fx = focusX.coerceIn(0f, 1f)
        val fy = focusY.coerceIn(0f, 1f)
        val scale = maxOf(viewWidth / bitmapWidth, viewHeight / bitmapHeight)
        val scaledW = bitmapWidth * scale
        val scaledH = bitmapHeight * scale
        val dx = -((scaledW - viewWidth) * fx)
        val dy = -((scaledH - viewHeight) * fy)
        outMatrix.setScale(scale, scale)
        outMatrix.postTranslate(dx, dy)
    }
}
