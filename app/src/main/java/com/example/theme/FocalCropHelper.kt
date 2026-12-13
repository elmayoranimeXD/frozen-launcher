package com.example.theme

import android.graphics.Bitmap
import android.graphics.Matrix
import android.view.View
import android.widget.ImageView
import com.example.R

/**
 * Aplica fondos de tema de cualquier relación de aspecto usando `centerCrop` con foco
 * configurable (`focusX`, `focusY` en rango 0.0..1.0) o `fitCenter`, sin listeners duplicados.
 */
object FocalCropHelper {

    private data class FocalRequest(
        var bitmap: Bitmap,
        var scaleTypeKey: String,
        var focusX: Float,
        var focusY: Float,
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
            imageView.imageMatrix = Matrix()
            imageView.setImageBitmap(bitmap)
            imageView.visibility = View.VISIBLE
            return
        }

        imageView.scaleType = ImageView.ScaleType.MATRIX
        imageView.setImageBitmap(bitmap)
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
                val bmp = holder.bitmap
                if (!bmp.isRecycled && iv.width > 0 && iv.height > 0) {
                    val m = Matrix()
                    computeFocalCropMatrix(
                        viewWidth = iv.width.toFloat(),
                        viewHeight = iv.height.toFloat(),
                        bitmapWidth = bmp.width.toFloat(),
                        bitmapHeight = bmp.height.toFloat(),
                        focusX = holder.focusX,
                        focusY = holder.focusY,
                        outMatrix = m
                    )
                    iv.imageMatrix = m
                }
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

        if (imageView.width > 0 && imageView.height > 0) {
            val matrix = Matrix()
            computeFocalCropMatrix(
                viewWidth = imageView.width.toFloat(),
                viewHeight = imageView.height.toFloat(),
                bitmapWidth = bitmap.width.toFloat(),
                bitmapHeight = bitmap.height.toFloat(),
                focusX = request.focusX,
                focusY = request.focusY,
                outMatrix = matrix
            )
            imageView.imageMatrix = matrix
        }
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
